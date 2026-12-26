package com.yuanyuan.report.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderMarkedTest;
import com.yuanyuan.report.infrastructure.DailyAggregateMapper;
import com.yuanyuan.report.infrastructure.readonly.DashboardQueries;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 付款后才标为测试单：普通桶减掉、测试桶加上，付款与退款各回原来的业务日（变更 iteration-5 #1056）。 */
class DailyAggregateServiceTest {

    static final Instant PAID = Instant.parse("2026-12-20T20:00:00Z");
    static final LocalDate PAID_DAY = LocalDate.of(2026, 12, 20);
    static final LocalDate REFUND_DAY = LocalDate.of(2026, 12, 22);

    final DailyAggregateMapper mapper = mock(DailyAggregateMapper.class);
    final DashboardQueries queries = mock(DashboardQueries.class);
    final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    final DailyAggregateService service =
            new DailyAggregateService(mapper, queries, guard, Clock.fixed(PAID.plusSeconds(400_000), ZoneOffset.UTC));

    @BeforeEach
    void stubs() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(queries.categoriesOf(any())).thenReturn(Map.of(9L, 30L));
        when(mapper.registerBuyer(any(), anyLong(), anyString(), eq(true), anyLong(), any()))
                .thenReturn(1);
        when(mapper.removeBuyer(any(), anyLong(), anyString(), anyLong())).thenReturn(1);
    }

    static OrderMarkedTest marked(boolean sole) {
        OrderLineBrief line = new OrderLineBrief(
                "S1",
                1,
                "GOODS",
                null,
                7,
                9,
                "t",
                null,
                Quantity.of(2),
                Money.usd("25.00"),
                Money.usd("50.00"),
                Map.of());
        return new OrderMarkedTest(
                "e1",
                "S1",
                PAID,
                "P1",
                42,
                1,
                PAID,
                List.of(line),
                Money.usd("54.00"),
                Money.usd("4.00"),
                Money.usd("0.00"),
                List.of(new OrderMarkedTest.Refund(
                        Instant.parse("2026-12-22T20:00:00Z"),
                        Money.usd("25.00"),
                        List.of(new OrderMarkedTest.RefundedLine(7, 9, "GOODS", Quantity.of(1), Money.usd("25.00"))))),
                sole,
                "self.vsmall.2c");
    }

    static BigDecimal amount(String v) {
        BigDecimal expected = new BigDecimal(v);
        return argThat(a -> a != null && a.compareTo(expected) == 0);
    }

    void added(
            LocalDate day, boolean test, int orders, String units, String gmv, String paid, String refund, int buyers) {
        verify(mapper)
                .add(
                        eq(day),
                        eq(1L),
                        eq(30L),
                        eq("self.vsmall.2c"),
                        eq(test),
                        eq(orders),
                        amount(units),
                        amount(gmv),
                        amount(paid),
                        amount(refund),
                        eq(buyers),
                        any());
    }

    @Test
    void movesPaymentAndRefundToTheTestBucketOnTheirOwnDays() {
        service.on(marked(true));
        added(PAID_DAY, false, -1, "-2", "-50.00", "-50.00", "0", -1);
        added(PAID_DAY, true, 1, "2", "50.00", "50.00", "0", 1);
        added(REFUND_DAY, false, 0, "0", "0", "0", "-25.00", 0);
        added(REFUND_DAY, true, 0, "0", "0", "0", "25.00", 0);
    }

    @Test
    void buyerWithOtherOrdersThatDayStaysCounted() {
        service.on(marked(false));
        verify(mapper, never()).removeBuyer(any(), anyLong(), anyString(), anyLong());
        added(PAID_DAY, false, -1, "-2", "-50.00", "-50.00", "0", 0);
    }

    @Test
    void replayedEventsAreIgnored() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(false);
        service.on(marked(true));
        verify(mapper, never())
                .add(
                        any(), anyLong(), anyLong(), any(), eq(false), anyInt(), any(), any(), any(), any(), anyInt(),
                        any());
    }
}
